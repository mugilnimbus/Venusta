package com.venusta.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * Today's date for the screens. Read it instead of LocalDate.now(), which a screen only reads when something else
 * redraws it, so an app left open or in the background kept showing yesterday.
 */
internal val LocalToday = compositionLocalOf<LocalDate> { LocalDate.now() }

/** Today's date, read again when the app returns to the foreground and when the day changes while it is open. */
@Composable
internal fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = ZonedDateTime.now()
                today = now.toLocalDate()
                kotlinx.coroutines.delay(millisToNextDateCheck(now))
            }
        }
    }
    return today
}

/** Until just after midnight, and at most a minute, so a changed clock or time zone shows soon too. */
internal fun millisToNextDateCheck(now: ZonedDateTime): Long {
    val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
    return (Duration.between(now, midnight).toMillis() + 1).coerceIn(1, 60_000)
}
