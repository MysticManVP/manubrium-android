package app.manubrium.android.ui

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.MainActivity
import app.manubrium.android.core.Graph
import app.manubrium.android.ui.components.AppButton
import app.manubrium.android.ui.components.BrandMark
import app.manubrium.android.ui.components.ButtonKind
import app.manubrium.android.ui.components.firstFocus
import app.manubrium.android.ui.theme.Bg
import app.manubrium.android.ui.theme.Type

private const val UNLOCK = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

/** Leaving for less than this doesn't lock the app again. */
private const val GRACE_MS = 30_000L

/** Whether this device has a fingerprint, face or screen lock to unlock with. */
fun canLock(context: Context) = BiometricManager.from(context).canAuthenticate(UNLOCK) == BiometricManager.BIOMETRIC_SUCCESS

/** Whether the app is locked now, and what to start once it is unlocked. Not saved anywhere: a restarted app is a locked one. */
class AppLock(startLocked: Boolean, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    var locked by mutableStateOf(startLocked)
        private set
    private var leftAt = 0L
    private var waiting: (() -> Unit)? = null

    fun left() {
        leftAt = clock()
    }

    /** Back in the app. [lockable]: the app lock is on and this device can unlock it. */
    fun returned(lockable: Boolean) {
        if (lockable && leftAt > 0 && clock() - leftAt > GRACE_MS) locked = true
        leftAt = 0
    }

    /** Runs [action] now, or after unlocking. Only the latest one is kept. */
    fun whenUnlocked(action: () -> Unit) {
        if (locked) waiting = action else action()
    }

    fun unlock() {
        locked = false
        waiting.also { waiting = null }?.invoke()
    }
}

/** Hides the app until unlocked, when the app lock is on. */
@Composable
fun LockGate(graph: Graph, content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val on = settings.appLock
    val lock = remember { (activity as? MainActivity)?.lock ?: AppLock(on && activity != null && canLock(activity)) }
    val holder = rememberSaveableStateHolder()

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { lock.left() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        lock.returned(on && activity != null && canLock(activity))
    }
    LaunchedEffect(on) { activity?.hideInRecents(on) }

    if (lock.locked && on) {
        val ask = { (activity as? FragmentActivity)?.let { prompt(it) { lock.unlock() } } }
        var asked by remember { mutableStateOf(false) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            // by itself only once: cancelling the PIN screen resumes the app too
            if (!asked) ask()
            asked = true
        }
        Column(Modifier.fillMaxSize().background(Bg), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            BrandMark(Modifier.size(64.dp))
            Text("Manubrium is locked", style = Type.Heading)
            AppButton("Unlock", { ask() }, Modifier.firstFocus(), ButtonKind.Primary)
        }
    } else {
        // taken off the screen while locked, sheets and all, then put back as it was
        holder.SaveableStateProvider("app") { content() }
    }
}

private fun prompt(activity: FragmentActivity, onUnlocked: () -> Unit) {
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onUnlocked()
    }
    val info = BiometricPrompt.PromptInfo.Builder().setTitle("Unlock Manubrium").setAllowedAuthenticators(UNLOCK).build()
    BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback).authenticate(info)
}

private fun Activity.hideInRecents(hide: Boolean) {
    if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide)
    else if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}
