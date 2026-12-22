package app.manubrium.android.ui.screens

import androidx.compose.runtime.Composable
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item

/** STUB: original or a smaller version, each with its bitrate and size. [onBack]: to the seasons, when it came from there. */
@Composable
fun DownloadSheet(graph: Graph, title: String, items: List<Item>, onBack: (() -> Unit)? = null, onClose: () -> Unit) {}

/** STUB: which seasons, and whether to leave out watched episodes; then [DownloadSheet] for all of it. */
@Composable
fun SeasonsSheet(graph: Graph, series: Item, seasons: List<Item>, onClose: () -> Unit) {}
