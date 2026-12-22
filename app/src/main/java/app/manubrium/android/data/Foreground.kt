package app.manubrium.android.data

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Whether the app is on screen. Background jobs also start the process, and shouldn't open connections. */
object Foreground {
    private val state get() = ProcessLifecycleOwner.get().lifecycle.currentStateFlow
    val now: Boolean get() = state.value.isAtLeast(Lifecycle.State.STARTED)
    val flow: Flow<Boolean> get() = state.map { it.isAtLeast(Lifecycle.State.STARTED) }.distinctUntilChanged()
}
