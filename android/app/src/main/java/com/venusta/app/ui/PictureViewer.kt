package com.venusta.app.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.venusta.app.data.ScannedPhotos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LARGEST_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** One picture on the whole screen: pinch or double-tap to zoom, drag to move, Back to close. */
@Composable
internal fun PictureViewer(picture: ImageBitmap, title: String, onClose: () -> Unit, onDelete: (() -> Unit)? = null, save: suspend (Context) -> Result<Unit>) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CoverWholeScreen()
        var zoom by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        fun show(newZoom: Float, newOffset: Offset, size: IntSize) {
            zoom = newZoom.coerceIn(1f, LARGEST_ZOOM)
            // The picture never leaves the screen.
            val x = size.width * (zoom - 1) / 2; val y = size.height * (zoom - 1) / 2
            offset = Offset(newOffset.x.coerceIn(-x, x), newOffset.y.coerceIn(-y, y))
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Image(
                picture, title,
                Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTransformGestures { _, pan, change, _ -> show(zoom * change, offset + pan, size) } }
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { show(if (zoom > 1f) 1f else DOUBLE_TAP_ZOOM, Offset.Zero, size) }) }
                    .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = offset.x; translationY = offset.y }
            )
            PictureButton(Icons.Default.Close, "Close picture", Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp), onClick = onClose)
            if (onDelete != null) PictureButton(Icons.Default.DeleteOutline, "Delete photo", Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp), onClick = onDelete)
            SaveToGalleryButton(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(12.dp), save)
        }
    }
}

/** A dialog window keeps clear of the system bars and the camera hole by itself, so a full-screen picture would start below them and lose its end. */
@Composable
private fun CoverWholeScreen() {
    val window = (LocalView.current.parent as DialogWindowProvider).window
    SideEffect {
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
        window.attributes = window.attributes.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
        }
    }
}

/** Saves a picture as a normal one in the gallery. Before Android 10 an app cannot do that without a permission, so there is no button. */
@Composable
internal fun SaveToGalleryButton(modifier: Modifier = Modifier, save: suspend (Context) -> Result<Unit>) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    PictureButton(if (saved) Icons.Default.Check else Icons.Default.Download, "Save to gallery", modifier, enabled = !saving) {
        saving = true
        scope.launch {
            val result = save(context)
            saved = result.isSuccess
            saving = false
            Toast.makeText(context, result.fold({ "Saved in Pictures/Venusta" }, { "Not saved: ${it.message}" }), Toast.LENGTH_SHORT).show()
        }
    }
}

/** A small round button that stays readable on any picture. */
@Composable
private fun PictureButton(icon: ImageVector, label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, modifier.size(40.dp).background(Color.Black.copy(alpha = .5f), CircleShape), enabled) {
        Icon(icon, label, Modifier.size(20.dp), tint = Color.White)
    }
}

/** A scanned photo that is loading or loaded. [picture] is null when it is loading, or when it is gone. */
internal class LoadedPhoto(val picture: ImageBitmap?, val loading: Boolean)

/** Reads the photo [id]. With [shortSide] the picture is reduced to about that many pixels, for a small preview. */
@Composable
internal fun rememberScannedPhoto(photos: ScannedPhotos, id: String, shortSide: Int? = null): LoadedPhoto {
    val photo by produceState(LoadedPhoto(null, true), id) {
        val jpeg = photos.jpeg(id)
        value = LoadedPhoto(jpeg?.let { withContext(Dispatchers.Default) { decode(it, shortSide) } }, false)
    }
    return photo
}

private fun decode(jpeg: ByteArray, shortSide: Int?): ImageBitmap? {
    val options = BitmapFactory.Options()
    if (shortSide != null) {
        options.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = (minOf(options.outWidth, options.outHeight) / shortSide).coerceAtLeast(1)
    }
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)?.asImageBitmap()
}

internal suspend fun saveScannedPhoto(context: Context, photos: ScannedPhotos, id: String, title: String): Result<Unit> {
    val jpeg = photos.jpeg(id) ?: return Result.failure(IllegalStateException("The photo could not be read"))
    return savePictureToGallery(context, title, "jpeg") { it.write(jpeg) }
}
