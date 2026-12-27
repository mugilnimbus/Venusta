package com.venusta.app.ui.assistant

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material3.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.venusta.app.ui.BackdropState
import com.venusta.app.ui.aiGlow
import com.venusta.app.ui.auroraEdge
import com.venusta.app.ui.auroraGradient
import com.venusta.app.ui.backdropBlur
import com.venusta.app.ui.invoice.createInvoiceCaptureUri
import com.venusta.app.ui.theme.VenustaVisuals
import kotlinx.coroutines.launch

/**
 * The message bar: the text field, a photo or file, the microphone and Send. It floats over the messages, in the
 * same place, size and shape as the dock on Home, so the bar does not jump when the chat opens.
 */
@Composable
internal fun MessageBar(
    input: String,
    onInput: (String) -> Unit,
    onSubmit: () -> Unit,
    voice: VoiceInputState,
    busy: Boolean,
    /** The edge light runs once as the assistant wakes up. */
    waking: Boolean,
    backdrop: BackdropState,
    onPhoto: (Uri) -> Unit,
    onPhotoError: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var photoMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val uri = cameraUri
        if (captured && uri != null) onPhoto(uri)
    }
    fun openCamera() {
        runCatching { createInvoiceCaptureUri(context) }
            .onSuccess { uri -> cameraUri = uri; camera.launch(uri) }
            .onFailure { onPhotoError(it.message ?: "The camera could not be opened") }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else onPhotoError("Camera permission is needed to take a photo. You can still choose an image.")
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) onPhoto(uri) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voice.start() else voice.microphoneRefused()
    }
    fun tapMic() {
        onPhotoError(null)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) voice.start()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    val composerShape = RoundedCornerShape(30.dp)
    val accents = VenustaVisuals.accents
    // While listening, the glow around the bar swells with the voice.
    val glowSpread by animateDpAsState(
        if (voice.voice.listening) 12.dp + 22.dp * voice.voice.level else 12.dp,
        spring(dampingRatio = .55f, stiffness = 420f),
        label = "voice glow"
    )
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 14.dp)
            .heightIn(min = 60.dp)
            .aiGlow(30.dp, spread = glowSpread)
            .auroraEdge(
                30.dp,
                active = voice.voice.listening || busy || waking,
                energy = if (voice.voice.listening) voice.voice.level else if (busy) .25f else .5f
            )
            .clip(composerShape)
            .backdropBlur(backdrop, 24.dp, accents.glassStrong.copy(alpha = accents.glassStrong.alpha * .8f), accents.glassStrong.copy(alpha = .94f).compositeOver(accents.background))
            .padding(7.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        AnimatedContent(
            targetState = voice.voice.listening,
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 70)) + scaleIn(tween(320, delayMillis = 40, easing = FastOutSlowInEasing), initialScale = .9f))
                    .togetherWith(fadeOut(tween(110)) + scaleOut(tween(160), targetScale = .96f))
                    .using(SizeTransform(clip = false) { _, _ -> spring(dampingRatio = .78f, stiffness = 360f) })
            },
            contentAlignment = Alignment.BottomCenter,
            label = "message bar"
        ) { listening ->
        if (listening) VoiceBar(
            voice = voice.voice,
            onServer = voice.onServer,
            onCancel = voice::cancel,
            onStop = voice::stop,
            onSend = voice::stopAndSend
        ) else Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box {
                ComposerCircle(Icons.Outlined.CameraAlt, "Add an invoice photo", enabled = !busy) { onPhotoError(null); photoMenu = true }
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
                onValueChange = { onInput(it.take(2_000)) },
                enabled = !busy,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSubmit() }),
                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                decorationBox = { field ->
                    Box(Modifier.heightIn(min = 46.dp).padding(horizontal = 8.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                        if (input.isEmpty()) Text("Ask, or add an entry…", color = accents.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        field()
                    }
                }
            )
            ComposerCircle(Icons.Default.Mic, "Speak a message", enabled = !busy, outlined = false, onClick = ::tapMic)
            ComposerCircle(Icons.AutoMirrored.Filled.Send, "Send", enabled = input.isNotBlank() && !busy, filled = true, onClick = onSubmit)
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
