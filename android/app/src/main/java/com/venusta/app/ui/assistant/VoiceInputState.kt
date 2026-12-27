package com.venusta.app.ui.assistant

import android.content.Context
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.venusta.app.ai.ServerSpeechClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Voice input: speech fills the message field; the user edits and sends it. When the assistant uses the
 * user's server, the server's Whisper model hears it; otherwise, or when the server does not answer,
 * Android's on-device recognizer does.
 */
internal class VoiceInputState(
    context: Context,
    private val scope: CoroutineScope,
    private val view: View,
    private val currentText: () -> String,
    private val onText: (String) -> Unit,
    private val onSend: () -> Unit,
    private val useServer: () -> Boolean
) {
    var voice by mutableStateOf(VoiceDraft())
        private set
    var onServer by mutableStateOf(false)
        private set
    /** Send as soon as the engine returns the words. */
    private var sendWhenDone = false
    /** The server's speech failed in this chat; use the phone until the chat closes. */
    private var serverSpeechDown = false
    private val client = ServerSpeechClient(context)
    private val events = object : VoiceEngine.Events {
        override fun onReady() = Unit
        override fun onLevel(level: Float) { voice = voice.level(level) }
        override fun onHeard(text: String) { voice = voice.heard(text, SystemClock.uptimeMillis(), restarts = !onServer) }
        override fun onFinished(text: String?, last: Boolean): Boolean {
            if (!voice.listening) return false
            if (last) voice = voice.stop()
            // Android ends each piece of speech after a short pause; keep listening until the user stops or goes quiet.
            voice.pieceEnded(text, SystemClock.uptimeMillis())?.let { next -> voice = next; return true }
            val (next, text) = voice.finish(text)
            voice = next
            onText(text)
            if (sendWhenDone) { sendWhenDone = false; onSend() }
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
            onText(text)
            sendWhenDone = false
            return false
        }
    }

    private val phoneSpeech = OnDeviceSpeech(context, events)
    private val serverSpeech = ServerSpeech(client, scope, events)
    private var speech: VoiceEngine = phoneSpeech

    fun start() {
        sendWhenDone = false
        voice = voice.start(currentText(), SystemClock.uptimeMillis())
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        if (!useServer() || serverSpeechDown) {
            onServer = false
            speech = phoneSpeech
            speech.start()
            return
        }
        scope.launch {
            val answers = client.available()
            if (!answers) serverSpeechDown = true
            if (!voice.listening) return@launch
            // Stop was tapped while the server was checked: nothing was recorded yet.
            if (voice.stopping) { val (next, text) = voice.finish(null); voice = next; onText(text); return@launch }
            onServer = answers
            val engine: VoiceEngine = if (answers) serverSpeech else phoneSpeech
            speech = engine
            engine.start()
        }
    }
    fun stop() {
        voice = voice.stop()
        speech.stop()
    }
    fun cancel() {
        val (next, text) = voice.cancel()
        voice = next
        onText(text)
        speech.cancel()
    }

    fun stopAndSend() { sendWhenDone = true; stop() }

    fun microphoneRefused() { voice = VoiceDraft(message = MIC_PERMISSION_MESSAGE) }

    fun destroy() { phoneSpeech.destroy(); serverSpeech.destroy() }
}

/** Voice input that stops when the user leaves the app; what was heard stays in the field. */
@Composable
internal fun rememberVoiceInput(input: () -> String, onText: (String) -> Unit, onSend: () -> Unit, useServer: Boolean): VoiceInputState {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val send by rememberUpdatedState(onSend)
    val server by rememberUpdatedState(useServer)
    val state = remember { VoiceInputState(context, scope, view, input, onText, { send() }, { server }) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && state.voice.listening) state.stop() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            state.destroy()
        }
    }
    return state
}
