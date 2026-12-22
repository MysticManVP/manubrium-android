package app.manubrium.android.ui

import androidx.compose.runtime.Composable
import app.manubrium.android.core.Graph

/** STUB: hides the app until unlocked, when the app lock is on. */
@Composable
fun LockGate(graph: Graph, content: @Composable () -> Unit) = content()
