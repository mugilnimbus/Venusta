package com.venusta.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material3.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.venusta.app.AssistantEntryDraft
import com.venusta.app.AssistantEntryKind
import com.venusta.app.AssistantEntrySource
import com.venusta.app.AssistantMessageRole
import com.venusta.app.AssistantUiState
import com.venusta.app.FinanceAssistantInferenceLocation
import com.venusta.app.SavedRecordRef
import com.venusta.app.compactLines
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.LoanDirection
import com.venusta.app.engineLine
import com.venusta.app.savedEntryView
import com.venusta.app.ui.theme.IncomeGreen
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
    var input by remember { mutableStateOf("") }
    var photoMenu by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var cameraUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val uri = cameraUri
        if (captured && uri != null) onPhoto(uri)
    }
    fun openCamera() {
        runCatching { createInvoiceCaptureUri(context) }
            .onSuccess { uri -> cameraUri = uri; camera.launch(uri) }
            .onFailure { photoError = it.message ?: "The camera could not be opened" }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else photoError = "Camera permission is needed to take a photo. You can still choose an image."
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) onPhoto(uri) }
    var showDetails by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    fun submit() {
        val value = input.trim()
        if (value.isNotBlank() && !state.busy) {
            input = ""
            onSend(value)
        }
    }
    // Voice input: speech fills the message field; the user edits and sends it. When the assistant uses the
    // user's server, the server's Whisper model hears it; otherwise, or when the server does not answer,
    // Android's on-device recognizer does.
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var voice by remember { mutableStateOf(VoiceDraft()) }
    /** ↑ while listening: send as soon as the engine returns the words. */
    var sendWhenDone by remember { mutableStateOf(false) }
    var voiceOnServer by remember { mutableStateOf(false) }
    /** The server's speech failed in this chat; use the phone until the chat closes. */
    var serverSpeechDown by remember { mutableStateOf(false) }
    val serverSpeechClient = remember { com.venusta.app.ServerSpeechClient(context) }
    val useServerSpeech = state.remoteConfigured && state.settings.inferenceLocation != com.venusta.app.FinanceAssistantInferenceLocation.ON_DEVICE
    val voiceEvents = remember {
        object : VoiceEngine.Events {
            override fun onReady() = Unit
            override fun onLevel(level: Float) { voice = voice.level(level) }
            override fun onHeard(text: String) { voice = voice.heard(text, SystemClock.uptimeMillis(), restarts = !voiceOnServer) }
            override fun onFinished(text: String?, last: Boolean): Boolean {
                if (!voice.listening) return false
                if (last) voice = voice.stop()
                // Android ends each piece of speech after a short pause; keep listening until the user stops or goes quiet.
                voice.pieceEnded(text, SystemClock.uptimeMillis())?.let { next -> voice = next; return true }
                val (next, text) = voice.finish(text)
                voice = next
                input = text
                if (sendWhenDone) { sendWhenDone = false; submit() }
                view.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK)
                return false
            }
            override fun onError(code: Int): Boolean {
                if (code == ERROR_SERVER_SPEECH) serverSpeechDown = true
                if (!voice.listening && code != ERROR_NO_ON_DEVICE) return false
                if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    voice.pieceEnded(null, SystemClock.uptimeMillis())?.let { next -> voice = next; return true }
                }
                val (next, text) = voice.fail(code)
                voice = next
                input = text
                sendWhenDone = false
                return false
            }
        }
    }
    val phoneSpeech = remember { OnDeviceSpeech(context, voiceEvents) }
    val serverSpeech = remember { ServerSpeech(serverSpeechClient, scope, voiceEvents) }
    var speech: VoiceEngine by remember { mutableStateOf(phoneSpeech) }
    fun startVoice() {
        sendWhenDone = false
        voice = voice.start(input, SystemClock.uptimeMillis())
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        if (!useServerSpeech || serverSpeechDown) {
            voiceOnServer = false
            speech = phoneSpeech
            speech.start()
            return
        }
        scope.launch {
            val onServer = serverSpeechClient.available()
            if (!onServer) serverSpeechDown = true
            if (!voice.listening) return@launch
            // Stop was tapped while the server was checked: nothing was recorded yet.
            if (voice.stopping) { val (next, text) = voice.finish(null); voice = next; input = text; return@launch }
            voiceOnServer = onServer
            val engine: VoiceEngine = if (onServer) serverSpeech else phoneSpeech
            speech = engine
            engine.start()
        }
    }
    fun stopVoice() {
        voice = voice.stop()
        speech.stop()
    }
    fun cancelVoice() {
        val (next, text) = voice.cancel()
        voice = next
        input = text
        speech.cancel()
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice() else voice = VoiceDraft(message = MIC_PERMISSION_MESSAGE)
    }
    fun tapMic() {
        photoError = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startVoice()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        // Leaving the app stops listening; what was heard stays in the field.
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && voice.listening) stopVoice() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            phoneSpeech.destroy()
            serverSpeech.destroy()
        }
    }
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
        if (voice.listening) cancelVoice()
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
                if (state.messages.isEmpty()) item(key = "welcome") {
                    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp))) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("What would you like to know?", fontWeight = FontWeight.SemiBold)
                            Text("Ask naturally about spending, cash flow, this cycle, balances, loans, credit cards, subscriptions, investments, groups, or upcoming payments.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("To add an entry, write \"Spent 250 on lunch from Cash\" or attach an invoice photo. You check every entry on a card before it is saved.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                items(state.messages, key = { it.id }) { message ->
                    val user = message.role == AssistantMessageRole.USER
                    val savedRef = message.saved
                    val undo = message.undo
                    if (savedRef != null && ledger != null) {
                        SavedEntryCard(savedRef, ledger, currencyCode, state.busy) { onEditSaved(savedRef) }
                        if (undo != null) UndoLine(undo.undone, state.busy) { onUndo(message.id) }
                        return@items
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
                        val bubble = if (user) RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp) else RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
                        Column(
                            Modifier.widthIn(max = if (user) 300.dp else 340.dp)
                                .then(if (user) Modifier.clip(bubble).background(auroraGradient()) else Modifier.glass(bubble))
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                                if (user) Text(message.text, color = Color.White)
                                else Text(chatMarkdown(message.text), color = MaterialTheme.colorScheme.onSurface)
                                if (message.authoritative) Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(6.dp).background(auroraGradient(), CircleShape))
                                    Text("  Numbers checked against your records", style = MaterialTheme.typography.labelSmall, color = VenustaVisuals.accents.muted)
                                }
                        }
                    }
                    if (undo != null) UndoLine(undo.undone, state.busy) { onUndo(message.id) }
                }
                items(state.entryDrafts, key = { "draft-${it.id}" }) { draft ->
                    val change = draft.change
                    if (change != null) {
                        ChangeCard(
                            draft, change, currencyCode, state.busy, onSave = { onConfirm(draft.id) }, onCancel = { onCancel(draft.id) },
                            onEdit = if (change.editableInApp) ({ onEditChange(draft) }) else null
                        )
                        return@items
                    }
                    EntryDraftCard(
                        draft, currencyCode, accounts, state.busy,
                        onSave = { onConfirm(draft.id) }, onReview = { onReview(draft) }, onCancel = { onCancel(draft.id) },
                        onAccount = { onDraftAccount(draft.id, it) },
                        categories = if (draft.type == com.venusta.app.data.TransactionType.INCOME) incomeCategories else expenseCategories,
                        onCategory = { proposal, chosen -> onDraftCategory(draft.id, proposal, chosen) }
                    )
                }
                if (state.partial.isNotBlank() || state.busy) item(key = "working") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        // What the model is doing now; the words cross-fade as the stage changes.
                        AnimatedContent(
                            targetState = state.progressLabel.ifBlank { "Thinking" },
                            transitionSpec = { (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 2 }).togetherWith(fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 2 }) },
                            label = "assistant stage"
                        ) { stage -> Text("$stage…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                photoError?.let { message -> item(key = "photo-error") { Text(message, color = MaterialTheme.colorScheme.error) } }
                voice.message?.let { message -> item(key = "voice-note") { Text(message, color = MaterialTheme.colorScheme.error) } }
            }

            // Same place, size and shape as the dock on Home, so the bar does not jump when the chat opens.
            val composerShape = RoundedCornerShape(30.dp)
            val accents = VenustaVisuals.accents
            // While listening, the glow around the bar swells with the voice.
            val glowSpread by animateDpAsState(
                if (voice.listening) 12.dp + 22.dp * voice.level else 12.dp,
                spring(dampingRatio = .55f, stiffness = 420f),
                label = "voice glow"
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { composerHeight = it.height }
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 14.dp)
                    .heightIn(min = 60.dp)
                    .aiGlow(30.dp, spread = glowSpread)
                    .auroraEdge(
                        30.dp,
                        active = voice.listening || state.busy || waking,
                        energy = if (voice.listening) voice.level else if (state.busy) .25f else .5f
                    )
                    .clip(composerShape)
                    .backdropBlur(chatBackdrop, 24.dp, accents.glassStrong.copy(alpha = accents.glassStrong.alpha * .8f), accents.glassStrong.copy(alpha = .94f).compositeOver(accents.background))
                    .padding(7.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                AnimatedContent(
                    targetState = voice.listening,
                    transitionSpec = {
                        (fadeIn(tween(220, delayMillis = 70)) + scaleIn(tween(320, delayMillis = 40, easing = FastOutSlowInEasing), initialScale = .9f))
                            .togetherWith(fadeOut(tween(110)) + scaleOut(tween(160), targetScale = .96f))
                            .using(SizeTransform(clip = false) { _, _ -> spring(dampingRatio = .78f, stiffness = 360f) })
                    },
                    contentAlignment = Alignment.BottomCenter,
                    label = "message bar"
                ) { listening ->
                if (listening) VoiceBar(
                    voice = voice,
                    onServer = voiceOnServer,
                    onCancel = ::cancelVoice,
                    onStop = ::stopVoice,
                    onSend = { sendWhenDone = true; stopVoice() }
                ) else Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box {
                        ComposerCircle(Icons.Outlined.CameraAlt, "Add an invoice photo", enabled = !state.busy) { photoError = null; photoMenu = true }
                        DropdownMenu(expanded = photoMenu, onDismissRequest = { photoMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Take photo") },
                                leadingIcon = { Icon(Icons.Default.PhotoCamera, null) },
                                onClick = {
                                    photoMenu = false
                                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
                                    else cameraPermission.launch(Manifest.permission.CAMERA)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Choose image or PDF") },
                                leadingIcon = { Icon(Icons.Default.PhotoLibrary, null) },
                                onClick = { photoMenu = false; gallery.launch(arrayOf("image/*", "application/pdf")) }
                            )
                        }
                    }
                    val textColor = MaterialTheme.colorScheme.onSurface
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it.take(2_000) },
                        enabled = !state.busy,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submit() }),
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        decorationBox = { field ->
                            Box(Modifier.heightIn(min = 46.dp).padding(horizontal = 8.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                                if (input.isEmpty()) Text("Ask, or add an entry…", color = accents.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                field()
                            }
                        }
                    )
                    ComposerCircle(Icons.Default.Mic, "Speak a message", enabled = !state.busy, outlined = false, onClick = ::tapMic)
                    ComposerCircle(Icons.AutoMirrored.Filled.Send, "Send", enabled = input.isNotBlank() && !state.busy, filled = true, onClick = ::submit)
                }
                }
            }
            }
        }
    }
    }
}

/** Undo for an assistant change, kept until the chat is cleared. */
@Composable
private fun UndoLine(undone: Boolean, busy: Boolean, onUndo: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        TextButton(onClick = onUndo, enabled = !undone && !busy) {
            Icon(Icons.AutoMirrored.Filled.Undo, null, Modifier.size(18.dp))
            Text(if (undone) "  Undone" else "  Undo")
        }
    }
}

/**
 * A change to the ledger the assistant prepared: an edit, a delete, or a new record of a kind
 * without its own entry card. It shows each field as it is and as it will be; nothing changes
 * until the user taps the button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChangeCard(
    draft: AssistantEntryDraft,
    change: com.venusta.app.AssistantRecordChange,
    @Suppress("UNUSED_PARAMETER") currencyCode: String,
    busy: Boolean,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onEdit: (() -> Unit)? = null
) {
    val delete = change.action == com.venusta.app.AssistantChangeAction.DELETE
    val edge = if (delete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).border(1.dp, edge.copy(alpha = .4f), RoundedCornerShape(24.dp))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when (change.action) {
                        com.venusta.app.AssistantChangeAction.DELETE -> Icons.Default.Delete
                        com.venusta.app.AssistantChangeAction.EDIT -> Icons.Default.Edit
                        com.venusta.app.AssistantChangeAction.ADD -> Icons.Default.EditNote
                    },
                    null, tint = if (delete) edge else LocalContentColor.current
                )
                Text("  " + change.title, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            }
            Text(change.subject, style = MaterialTheme.typography.bodyMedium)
            change.rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(row.label, Modifier.width(96.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Column(Modifier.weight(1f)) {
                        when {
                            row.before != null && row.after != null -> {
                                Text(row.before, style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted, textDecoration = TextDecoration.LineThrough)
                                Text(row.after, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                            row.after != null -> Text(row.after, style = MaterialTheme.typography.bodyMedium)
                            else -> Text(row.before.orEmpty(), style = MaterialTheme.typography.bodyMedium, textDecoration = if (delete) TextDecoration.LineThrough else null)
                        }
                    }
                }
            }
            if (draft.warnings.isNotEmpty()) {
                Text("Check first", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                draft.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (delete) Button(
                    onClick = onSave, enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                ) { Text("Delete") }
                else GradientButton(if (change.action == com.venusta.app.AssistantChangeAction.ADD) "Save" else "Save change", onClick = onSave, enabled = !busy)
                if (onEdit != null) OutlinedButton(onClick = onEdit, enabled = !busy) { Text("Edit") }
                TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
            }
            Text("You can undo this from the chat.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The entry the assistant prepared. Nothing is saved until the user taps Save. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryDraftCard(
    draft: AssistantEntryDraft,
    currencyCode: String,
    accounts: List<FinancialAccount>,
    busy: Boolean,
    onSave: () -> Unit,
    onReview: () -> Unit,
    onCancel: () -> Unit,
    onAccount: (String) -> Unit,
    categories: List<String>,
    onCategory: (proposal: String, chosen: String) -> Unit
) {
    var accountMenu by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .35f), RoundedCornerShape(24.dp))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (draft.source == AssistantEntrySource.PHOTO) Icons.Default.ReceiptLong else Icons.Default.EditNote, null)
                val loan = draft.loan
                Text(
                    when (draft.kind) {
                        AssistantEntryKind.LOAN -> if (loan?.direction == LoanDirection.BORROWED) "  New loan · you borrowed" else "  New loan · you lent"
                        AssistantEntryKind.LOAN_PAYMENT -> if (draft.loanPayment?.direction == LoanDirection.BORROWED) "  Loan payment · you pay back" else "  Loan payment · paid back to you"
                        AssistantEntryKind.INVESTMENT -> if (draft.investment?.investmentId == null) "  New investment" else "  Money into an investment"
                        AssistantEntryKind.TRANSFER -> "  Transfer between your accounts"
                        AssistantEntryKind.INCOME -> "  New income"
                        AssistantEntryKind.EXPENSE -> "  New expense"
                        AssistantEntryKind.CHANGE -> "  " + (draft.change?.title ?: "Change")
                        AssistantEntryKind.SETTING -> "  Setting"
                    },
                    Modifier.weight(1f), fontWeight = FontWeight.Bold
                )
                Text(
                    money(draft.amountMinor, currencyCode),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    // A loan is debt, not earnings, so it never shows in the income colour.
                    color = if (draft.kind == AssistantEntryKind.INCOME) IncomeGreen else MaterialTheme.colorScheme.onSurface
                )
            }
            if (draft.note.isNotBlank()) Text(draft.note.lineSequence().first(), style = MaterialTheme.typography.bodyMedium)
            when (draft.kind) {
                AssistantEntryKind.LOAN -> draft.loan?.let { loan ->
                    DetailRow(if (loan.direction == LoanDirection.BORROWED) "From" else "To", loan.counterparty)
                    DetailRow("Repay by", loan.dueDate.toString())
                    DetailRow("Plan", "One repayment, no interest")
                }
                AssistantEntryKind.LOAN_PAYMENT -> draft.loanPayment?.let { DetailRow("Loan with", it.counterparty) }
                AssistantEntryKind.INVESTMENT -> draft.investment?.let { DetailRow("Investment", it.name) }
                AssistantEntryKind.TRANSFER -> Unit // "To" follows the From account below.
                else -> DetailRow("Category", draft.suggestedNewCategory?.let { "$it (new)" } ?: draft.category)
            }
            DetailRow("Date", draft.date.toString())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (draft.kind == AssistantEntryKind.TRANSFER) "From" else "Account", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Box {
                    TextButton(onClick = { accountMenu = true }, enabled = !busy) {
                        Text(draft.accountName.ifBlank { "Choose account" })
                        Icon(Icons.Default.ArrowDropDown, "Change account")
                    }
                    DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                        accounts.filter { it.active }.forEach { account ->
                            DropdownMenuItem(text = { Text(account.name) }, onClick = { accountMenu = false; onAccount(account.id) })
                        }
                    }
                }
            }
            if (draft.kind == AssistantEntryKind.TRANSFER) DetailRow("To", draft.toAccountName)
            if (draft.lines.size > 1) {
                HorizontalDivider()
                draft.lines.forEach { line ->
                    Row(Modifier.fillMaxWidth()) {
                        Text("${line.description} · ${line.category}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Text(money(line.amountMinor, currencyCode), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (draft.source == AssistantEntrySource.PHOTO) {
                AssistChip(
                    onClick = {}, enabled = false,
                    leadingIcon = { Icon(if (draft.totalCrossChecked) Icons.Default.Verified else Icons.Default.Info, null, Modifier.size(18.dp)) },
                    label = { Text(if (draft.totalCrossChecked) "Total confirmed by two separate reads" else "Total read once; check it") }
                )
            }
            if (draft.warnings.isNotEmpty()) {
                Text("Check first", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                draft.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            draft.pendingCategory?.let { name ->
                NewCategoryQuestion(
                    name, draft.lines.filter { it.suggestedNewCategory.equals(name, true) }.map { it.description }, categories, enabled = !busy
                ) { onCategory(name, it) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("Save", onClick = onSave, enabled = draft.canSaveDirectly && !busy)
                OutlinedButton(onClick = onReview, enabled = !busy) { Text("Review and edit") }
                TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
            }
            if (!draft.canSaveDirectly) Text(
                if (draft.pendingCategory != null) "Choose the category before saving." else "Open Review to check the details before saving.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** How full the model's context is, as a ring. Tapping it opens the full telemetry. */
@Composable
private fun ContextRing(used: Int, limit: Int, onClick: () -> Unit) {
    val fraction = if (limit > 0) (used.toFloat() / limit).coerceIn(0f, 1f) else 0f
    val accents = VenustaVisuals.accents
    val track = accents.glassEdge
    // Calm while there is room; amber, then red, as the conversation nears the limit.
    val colors = when {
        fraction >= .9f -> listOf(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.error)
        fraction >= .7f -> listOf(Color(0xFFF5B841), Color(0xFFF08A3C))
        else -> listOf(accents.gradientStart, accents.gradientEnd)
    }
    val percent = (fraction * 100).toInt()
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Show telemetry", onClick = onClick)
            .semantics { contentDescription = "Context $percent percent used. Show telemetry" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(30.dp)) {
            val stroke = 3.5.dp.toPx()
            val inset = stroke / 2
            val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
            drawArc(track, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
            if (fraction > 0f) drawArc(
                Brush.sweepGradient(colors + colors.first()), -90f, 360f * fraction.coerceAtLeast(.02f), false, topLeft, arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
        }
        Text("$percent", style = MaterialTheme.typography.labelSmall, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Everything the session measured, in one place: context, tokens, speed and the last steps. */
@Composable
private fun TelemetryDialog(state: AssistantUiState, onDismiss: () -> Unit) {
    val t = state.telemetry
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Session telemetry") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailRow("Model", t.modelName)
                DetailRow("Runs on", t.backend)
                DetailRow("Context in use", "${t.estimatedContextTokens} / ${t.contextLimit} tokens")
                HorizontalDivider()
                DetailRow("Requests", "${t.requestCount}")
                DetailRow("Tool calls", "${t.toolCallCount}")
                DetailRow("Prompt processed", "${t.promptTokensProcessed} tokens")
                DetailRow("Cached prompt", "${t.cachedPromptTokens} tokens")
                DetailRow("Output generated", "${t.outputTokensGenerated} tokens")
                DetailRow("Session total", "${t.totalTokensUsed} tokens")
                DetailRow("Lifetime total", "${state.lifetimeTelemetry.totalTokens} tokens")
                if (t.requestCount > 0) {
                    HorizontalDivider()
                    DetailRow("Last reply", "${t.lastGenerationMilliseconds} ms")
                    DetailRow("First word after", "${t.lastTimeToFirstTokenMilliseconds} ms")
                    DetailRow("Speed", String.format(java.util.Locale.ROOT, "%.1f tokens/s", t.lastTokensPerSecond))
                }
                if (t.trace.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Steps, newest last", style = MaterialTheme.typography.labelLarge)
                    t.trace.takeLast(12).forEach { event ->
                        Text("${event.label}: ${event.detail}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    )
}

/** A saved entry, shown from the ledger as it is now, with Edit opening the normal editor. */
@Composable
private fun SavedEntryCard(ref: SavedRecordRef, ledger: FinanceState, currencyCode: String, busy: Boolean, onEdit: () -> Unit) {
    val view = remember(ref, ledger) { savedEntryView(ref, ledger) }
    val lines = remember(view) { view?.compactLines() }
    Row(
        Modifier.widthIn(max = 360.dp).fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.CheckCircle, "Saved", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (view == null || lines == null) {
                Text("Saved entry removed", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text("It is no longer in your ledger.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(lines.first, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        money(view.amountMinor, currencyCode), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                        color = if (view.income) IncomeGreen else MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(lines.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (view != null) IconButton(onClick = onEdit, enabled = !busy, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Default.Edit, "Edit saved entry", Modifier.size(18.dp), tint = VenustaVisuals.accents.muted)
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * The engine line under the title. Tapping it offers this phone and the server; a choice that is not
 * set up is shown disabled with what it needs.
 */
@Composable
private fun EngineSwitch(state: AssistantUiState, onSwitch: (FinanceAssistantInferenceLocation) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clickable(enabled = !state.busy && state.inferenceAvailable) { open = true }
                .semantics { role = Role.Button; contentDescription = "Where the assistant runs: ${state.engineLine()}. Tap to switch." },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(state.engineLine(), style = MaterialTheme.typography.labelMedium, color = VenustaVisuals.accents.muted)
            if (state.inferenceAvailable) Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp), tint = VenustaVisuals.accents.muted)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val current = state.settings.inferenceLocation
            listOf(
                Triple(FinanceAssistantInferenceLocation.ON_DEVICE, "This phone", if (state.runtimeInstalled) "Private and offline; adds entries and looks things up" else "Install Nimbus AI to use it"),
                Triple(FinanceAssistantInferenceLocation.PRIVATE_SERVER, "Your server", if (state.remoteConfigured) "Larger model; can also edit, delete and change settings" else "Sign in to your Venusta server to use it")
            ).forEach { (location, label, hint) ->
                val ready = if (location == FinanceAssistantInferenceLocation.ON_DEVICE) state.runtimeInstalled else state.remoteConfigured
                DropdownMenuItem(
                    text = { Column { Text(label); Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                    trailingIcon = if (location == current) ({ Icon(Icons.Default.Check, "Selected") }) else null,
                    enabled = ready,
                    onClick = {
                        open = false
                        // The chat stays: the next message opens it on the new place with the whole conversation.
                        if (location != current) onSwitch(location)
                    }
                )
            }
        }
    }
}

/** The message bar while listening: the words so far, a live waveform, and ✕, stop and send. */
@Composable
private fun VoiceBar(voice: VoiceDraft, onServer: Boolean, onCancel: () -> Unit, onStop: () -> Unit, onSend: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        // Up to four lines show; longer speech scrolls so the newest words stay in view.
        val scroll = rememberScrollState()
        LaunchedEffect(voice.fieldText) { scroll.animateScrollTo(scroll.maxValue) }
        Text(
            voice.fieldText.ifBlank { if (onServer) "Listening… speech goes only to your server" else "Listening… speech stays on this phone" },
            color = if (voice.fieldText.isBlank()) VenustaVisuals.accents.muted else MaterialTheme.colorScheme.onSurface,
            style = if (voice.fieldText.isBlank()) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 8.dp)
                .heightIn(max = 104.dp).verticalScroll(scroll)
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ComposerCircle(Icons.Default.Close, "Discard what was heard", onClick = onCancel)
            VoiceWaveform(voice.level, Modifier.weight(1f).height(32.dp).padding(horizontal = 10.dp))
            ComposerCircle(Icons.Default.Stop, "Stop listening and edit the text", onClick = onStop)
            ComposerCircle(Icons.Default.ArrowUpward, "Stop listening and send", filled = true, onClick = onSend)
        }
    }
}

/**
 * Dots that rise into bars with the voice. A new sample enters on the right every [WAVE_STEP_MS] and the
 * whole line glides left at frame rate, so the last 3 seconds of speech flow across the bar.
 */
@Composable
private fun VoiceWaveform(level: Float, modifier: Modifier) {
    val accents = VenustaVisuals.accents
    val color = accents.muted
    val start = accents.gradientStart
    val end = accents.gradientEnd
    // Each bar holds the loudest level heard during its step, so syllables show as spikes.
    val loudest = remember { floatArrayOf(0f) }
    loudest[0] = maxOf(loudest[0], level)
    val current by rememberUpdatedState(level)
    val samples = remember { FloatArray(WAVE_SAMPLES) }
    var head by remember { mutableIntStateOf(0) }
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = withFrameMillis { it }
        while (true) {
            withFrameMillis { now ->
                while (now - last >= WAVE_STEP_MS) {
                    samples[head] = maxOf(loudest[0], current * .85f)
                    loudest[0] = 0f
                    head = (head + 1) % WAVE_SAMPLES
                    last += WAVE_STEP_MS
                }
                phase = (now - last).toFloat() / WAVE_STEP_MS
            }
        }
    }
    Canvas(modifier) {
        val aurora = Brush.horizontalGradient(listOf(start, end), 0f, size.width)
        val slot = size.width / (WAVE_SAMPLES - 1)
        val centre = size.height / 2
        val bar = 2.dp.toPx()
        val shift = phase * slot
        for (age in 0 until WAVE_SAMPLES) {
            // age 0 is the oldest sample, on the left.
            val value = samples[(head + age) % WAVE_SAMPLES]
            val x = slot * age - shift
            if (x < -bar) continue
            if (value < .08f) {
                drawCircle(color.copy(alpha = .45f), radius = 1.5.dp.toPx(), center = Offset(x, centre))
            } else {
                val height = maxOf(bar * 1.5f, value * size.height)
                drawRoundRect(
                    brush = aurora,
                    alpha = .6f + value * .4f,
                    topLeft = Offset(x - bar / 2, centre - height / 2),
                    size = Size(bar, height),
                    cornerRadius = CornerRadius(bar / 2)
                )
            }
        }
    }
}

/** A 46 dp round button, as on the Home dock: outlined, or filled with the accent gradient. */
@Composable
private fun ComposerCircle(icon: ImageVector, description: String, enabled: Boolean = true, filled: Boolean = false, outlined: Boolean = true, onClick: () -> Unit) {
    val accents = VenustaVisuals.accents
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(46.dp).semantics { contentDescription = description },
        shape = CircleShape,
        color = Color.Transparent,
        border = if ((filled && enabled) || !outlined) null else BorderStroke(1.dp, accents.glassEdge),
        contentColor = when {
            filled && enabled -> accents.onGradient
            enabled -> accents.muted
            else -> accents.muted.copy(alpha = .55f)
        }
    ) {
        Box(
            Modifier.fillMaxSize().then(if (filled && enabled) Modifier.background(auroraGradient()) else Modifier),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, Modifier.size(21.dp)) }
    }
}
