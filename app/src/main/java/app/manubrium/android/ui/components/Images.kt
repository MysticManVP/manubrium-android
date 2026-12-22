package app.manubrium.android.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.Picture
import app.manubrium.android.ui.theme.EmptyA
import app.manubrium.android.ui.theme.EmptyB
import app.manubrium.android.ui.theme.Muted
import app.manubrium.android.ui.theme.Surface
import app.manubrium.android.ui.theme.Type
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A picture from the server, over its blur while it loads. [fallback] is written in its place when
 * there is none. [under]: a smaller copy that is probably already here (the card that was tapped).
 */
@Composable
fun ServerImage(
    picture: Picture?,
    modifier: Modifier = Modifier,
    fallback: String? = null,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    under: Picture? = null,
) {
    var failed by remember(picture?.url) { mutableStateOf(false) }
    Box(modifier) {
        if (picture == null || failed) {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(EmptyA, EmptyB))), Alignment.Center) {
                if (fallback != null) Text(fallback, Modifier.padding(8.dp), Muted, style = Type.CardTitle, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        } else {
            val blur = rememberBlur(if (contentScale == ContentScale.Crop) picture.blurhash else null)
            if (blur != null) Image(blur, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            else if (contentScale == ContentScale.Crop) Box(Modifier.fillMaxSize().background(Surface))
            if (under != null) AsyncImage(under.url, null, Modifier.fillMaxSize(), contentScale = contentScale)
            AsyncImage(picture.url, contentDescription, Modifier.fillMaxSize(), contentScale = contentScale, onError = { failed = true })
        }
    }
}

@Composable
private fun rememberBlur(hash: String?): ImageBitmap? = produceState(hash?.let(Blurhash::cached), hash) {
    value = hash?.let { Blurhash.cached(it) ?: withContext(Dispatchers.Default) { Blurhash.image(it) } }
}.value
