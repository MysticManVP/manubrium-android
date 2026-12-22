package app.manubrium.android.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import app.manubrium.android.R
import app.manubrium.android.core.Account
import app.manubrium.android.core.Graph
import app.manubrium.android.ui.theme.AccentGrad
import app.manubrium.android.ui.theme.Ink
import app.manubrium.android.ui.theme.Panel
import app.manubrium.android.ui.theme.Type
import coil3.compose.AsyncImage

/** The jellyfish. */
@Composable
fun BrandMark(modifier: Modifier = Modifier) = Image(painterResource(R.drawable.ic_mark), null, modifier)

@Composable
fun Avatar(graph: Graph, account: Account?, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(AccentGrad), Alignment.Center) {
        val picture = account?.let(graph.api::userImage)
        var shown by remember(picture) { mutableStateOf(false) }
        // the letter only stands in for a picture: it would show through one with clear parts
        if (!shown) Text(account?.userName?.take(1)?.uppercase().orEmpty(), color = Ink, style = Type.Button.copy(fontSize = (size.value * 0.44f).sp))
        if (picture != null) AsyncImage(
            picture, account.userName, Modifier.fillMaxSize().then(if (shown) Modifier.background(Panel) else Modifier),
            contentScale = ContentScale.Crop, onSuccess = { shown = true },
        )
    }
}
