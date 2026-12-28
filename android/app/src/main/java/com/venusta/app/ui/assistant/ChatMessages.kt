package com.venusta.app.ui.assistant

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.venusta.app.assistant.AssistantMessageRole
import com.venusta.app.assistant.AssistantUiMessage
import com.venusta.app.assistant.AssistantUiState
import com.venusta.app.assistant.SavedRecordRef
import com.venusta.app.data.FinanceState
import com.venusta.app.data.ScannedPhotos
import com.venusta.app.ui.PictureViewer
import com.venusta.app.ui.SaveToGalleryButton
import com.venusta.app.ui.auroraGradient
import com.venusta.app.ui.glass
import com.venusta.app.ui.rememberScannedPhoto
import com.venusta.app.ui.saveScannedPhoto
import com.venusta.app.ui.theme.VenustaVisuals

/** What the empty chat says. */
@Composable
internal fun ChatWelcome() {
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What would you like to know?", fontWeight = FontWeight.SemiBold)
            Text("Ask naturally about spending, cash flow, this cycle, balances, loans, credit cards, subscriptions, investments, groups, or upcoming payments.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("To add an entry, write \"Spent 250 on lunch from Cash\" or attach an invoice photo. You check every entry on a card before it is saved.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One message, its photo, its chart, or the card of the record it saved. */
@Composable
internal fun ChatMessage(message: AssistantUiMessage, state: AssistantUiState, ledger: FinanceState?, onEditSaved: (SavedRecordRef) -> Unit, onUndo: (String) -> Unit, photos: ScannedPhotos, withPhoto: Set<String>) {
    val user = message.role == AssistantMessageRole.USER
    val savedRef = message.saved
    val undo = message.undo
    if (savedRef != null && ledger != null) {
        SavedEntryCard(savedRef, ledger, state.busy) { onEditSaved(savedRef) }
        if (undo != null) UndoLine(undo.undone, state.busy) { onUndo(message.id) }
        return
    }
    if (message.chart != null) return ChartCard(message.chart)
    if (message.id in withPhoto) return SentPhoto(message, photos)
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

/** A photo that the user sent. Its place is kept while it loads, so the chat does not jump. A tap opens it on the whole screen. */
@Composable
private fun SentPhoto(message: AssistantUiMessage, photos: ScannedPhotos) {
    val photo = rememberScannedPhoto(photos, message.id)
    var open by remember { mutableStateOf(false) }
    val save: suspend (Context) -> Result<Unit> = { saveScannedPhoto(it, photos, message.id, message.text) }
    val shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        val picture = photo.picture
        if (picture == null) Box(Modifier.size(240.dp, 320.dp).glass(shape))
        else Box(Modifier.clip(shape).clickable(onClickLabel = "Open photo") { open = true }) {
            Image(picture, message.text, Modifier.sizeIn(maxWidth = 240.dp, maxHeight = 320.dp))
            SaveToGalleryButton(Modifier.align(Alignment.BottomEnd).padding(8.dp), save)
        }
    }
    photo.picture?.takeIf { open }?.let { PictureViewer(it, message.text, { open = false }, save = save) }
}

/** What the model is doing now. */
@Composable
internal fun WorkingLine(progressLabel: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        // What the model is doing now; the words cross-fade as the stage changes.
        AnimatedContent(
            targetState = progressLabel.ifBlank { "Thinking" },
            transitionSpec = { (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 2 }).togetherWith(fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 2 }) },
            label = "assistant stage"
        ) { stage -> Text("$stage…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
