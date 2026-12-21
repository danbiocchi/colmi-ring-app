package dev.ringlab.app.screens.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.ringlab.app.RingController
import dev.ringlab.app.ui.ModelRead
import dev.ringlab.app.ui.ModelReader
import dev.ringlab.app.ui.ScreenSources

/**
 * A screen model read off the main thread, with how the read stands: pending until the first
 * read has finished, failed when the newest read failed, else the value (null when no ring is stored).
 *
 * Read again when [keys] change and when the controller says the stored science data may have changed
 * (c.storedEpoch: after a science pass, a user action, a sync). It does not follow c.home: that is republished
 * about every 10 s while live heart rate runs, and a model read is a database read. One read is in flight per
 * screen; a change during it reads once more afterwards ([ModelReader]).
 * [build] runs on Dispatchers.IO inside the controller's one-at-a-time science section: keep it a call of a pure
 * model function; it must not touch Compose state.
 */
@Composable
fun <T> rememberModelRead(c: RingController, vararg keys: Any?, build: (ScreenSources) -> T): State<ModelRead<T>> {
    val state = remember { mutableStateOf(ModelRead<T>(null, pending = true, failed = false)) }
    val latestBuild = rememberUpdatedState(build)
    val reader = remember {
        ModelReader<T>(
            read = { then -> c.readModel({ latestBuild.value(it) }) { built, failed -> then(built, failed) } },
            publish = { state.value = it },
        )
    }
    DisposableEffect(c.storedEpoch, *keys) {
        reader.request()
        onDispose { }
    }
    DisposableEffect(Unit) { onDispose { reader.close() } }
    return state
}

/** [rememberModelRead] as the value alone: null until the first read has finished, when no ring is stored, or when the read failed. */
@Composable
fun <T> rememberModel(c: RingController, vararg keys: Any?, build: (ScreenSources) -> T): State<T?> {
    val read = rememberModelRead(c, *keys, build = build)
    return remember(read) { derivedStateOf { read.value.value } }
}
