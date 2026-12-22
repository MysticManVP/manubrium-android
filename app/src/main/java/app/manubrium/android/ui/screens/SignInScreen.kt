package app.manubrium.android.ui.screens

import android.content.ClipData
import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.*
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.theme.*
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Step { Server, Login, Code }

private class Server(val url: String, val info: PublicInfo, val users: List<User>, val quick: Boolean)

@Composable
fun SignInScreen(graph: Graph, adding: Boolean, onCancel: () -> Unit) {
    val m = LocalMetrics.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("signin", Context.MODE_PRIVATE) }
    var address by rememberSaveable { mutableStateOf(prefs.getString("lastServer", null).orEmpty()) }
    var server by remember { mutableStateOf<Server?>(null) }
    var step by remember { mutableStateOf(Step.Server) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(if (sessionExpired) "Session expired — please sign in again." else "") }
    LaunchedEffect(Unit) { sessionExpired = false }

    fun connect(typed: String) {
        if (busy || typed.isBlank()) return
        address = typed.trim()
        busy = true
        error = ""
        scope.launch {
            try {
                val (url, info) = graph.api.findServer(JellyfinApi.normalizeServer(typed))
                prefs.edit { putString("lastServer", url) }
                server = coroutineScope {
                    val users = async { quietly { graph.api.publicUsers(url) }.orEmpty() }
                    val quick = async { graph.api.quickConnectEnabled(url) }
                    Server(url, info, users.await(), quick.await())
                }
                // typing with a remote is a chore
                step = if (m.tv && server?.quick == true) Step.Code else Step.Login
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(typed.trim())) "Could not reach a Jellyfin server at that address."
                else "Could not reach a Jellyfin server there over https. If yours has no https (common on a home network), type http:// in front of the address."
            } finally {
                busy = false
            }
        }
    }
    fun go(to: Step) {
        error = ""
        step = to
    }

    Box(Modifier.fillMaxSize().background(Bg).glows()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(vertical = 24.dp, horizontal = m.side), Arrangement.Center, Alignment.CenterHorizontally) {
            val card = if (m.compact) Modifier.widthIn(max = 420.dp) else Modifier.widthIn(max = 460.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).background(Panel.copy(alpha = 0.85f)).border(1.dp, Border, androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).padding(36.dp)
            Column(card.fillMaxWidth(), Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    BrandMark(Modifier.bobbing().size(46.dp))
                    Text("Manubrium", Modifier.semantics { heading() }, style = Type.Screen.copy(fontSize = 30.sp))
                }
                if (adding) Text("Add an account", Modifier.fillMaxWidth(), Muted, style = Type.PanelTitle, textAlign = TextAlign.Center)
                val s = server
                when {
                    step == Step.Server || s == null -> ServerStep(graph, address, { address = it }, busy, error, ::connect)
                    step == Step.Code -> CodeStep(graph, s) { go(Step.Login) }
                    else -> LoginStep(graph, s, { go(Step.Code) }) { go(Step.Server) }
                }
                if (adding) AppButton("Cancel", onCancel, Modifier.fillMaxWidth(), ButtonKind.Ghost)
            }
        }
    }
}

@Composable
private fun ServerStep(graph: Graph, address: String, onAddress: (String) -> Unit, busy: Boolean, error: String, connect: (String) -> Unit) {
    var found by remember { mutableStateOf(emptyList<Discovery.Found>()) }
    var looking by remember { mutableStateOf(true) }
    val accounts by graph.accounts.all.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        quietly { graph.discovery.find().collect { found = it } }
        looking = false
    }
    Text("Connect to your Jellyfin server", color = Muted)
    val used = accounts.distinctBy { it.server }.filter { a -> found.none { it.address.trimEnd('/') == a.server } }
    Column {
        Row(Modifier.heightIn(min = 32.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Text("On your network", Modifier.semantics { heading() }, Dim, style = Type.Meta)
            if (looking) CircularProgressIndicator(Modifier.size(14.dp), Dim, 2.dp)
        }
        for (f in found) ServerRow(f.name, f.address, busy) { connect(f.address) }
        if (found.isEmpty()) Text(if (looking) "Looking for servers…" else "None found here. Type the address below.", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Dim, style = Type.Meta)
        if (used.isNotEmpty()) Text("Used before", Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() }, Dim, style = Type.Meta)
        for (a in used) ServerRow(a.serverName, a.server, busy) { connect(a.server) }
    }
    Field(
        address, onAddress, "https://jellyfin.example.com", Modifier.semantics { contentDescription = "Server address" },
        KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Uri, ImeAction.Go),
    ) { connect(address) }
    ErrorLine(error)
    AppButton(if (busy) "Connecting…" else "Connect", { connect(address) }, Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = address.isNotBlank() && !busy)
}

@Composable
private fun ServerRow(name: String, address: String, busy: Boolean, onClick: () -> Unit) {
    Row(Modifier.padding(vertical = 4.dp).fillMaxWidth().tap(enabled = !busy, press = 0.98f, onClick = onClick).background(Surface2).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.PanelTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(address, color = Dim, style = Type.CardSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Next, null, Modifier.size(18.dp), Muted)
    }
}

@Composable
private fun LoginStep(graph: Graph, server: Server, onCode: () -> Unit, onChange: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    // not saveable: a password has no business in saved state
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun signIn() {
        if (busy || name.isBlank()) return
        busy = true
        error = ""
        scope.launch {
            try {
                graph.api.signIn(server.url, name.trim(), password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when ((e as? ServerException)?.status) {
                    null -> "Could not reach the server. Check your connection and try again."
                    401 -> "Wrong username or password."
                    else -> "The server refused the sign-in (${e.message})."
                }
            }
            busy = false
        }
    }
    Text(
        buildAnnotatedString {
            append("Sign in to ")
            withStyle(SpanStyle(TextMain, fontWeight = FontWeight.SemiBold)) { append(server.info.serverName?.ifBlank { null } ?: server.url) }
            server.info.version?.let { withStyle(SpanStyle(Dim)) { append(" · $it") } }
        },
        color = Muted,
    )
    if (server.users.isNotEmpty()) FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(8.dp)) {
        for (u in server.users) {
            val on = u.name == name
            Column(
                Modifier.tap { name = u.name; password = "" }.then(if (on) Modifier.border(2.dp, Accent, Radius.Field) else Modifier).widthIn(min = 84.dp, max = 110.dp).semantics { selected = on }.padding(10.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(AccentGrad), Alignment.Center) {
                    Text(u.name.take(1).uppercase(), color = Ink, style = Type.Heading)
                    if (u.primaryImageTag != null) AsyncImage(graph.api.url("/Users/${u.id}/Images/Primary", mapOf("tag" to u.primaryImageTag, "width" to 168), server.url).toString(), null, Modifier.fillMaxSize())
                }
                Text(u.name, color = if (on) TextMain else Muted, style = Type.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    Field(name, { name = it }, "Username", Modifier.semantics { contentType = ContentType.Username }, KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Text, ImeAction.Next))
    Field(
        password, { password = it }, "Password", Modifier.semantics { contentType = ContentType.Password }, KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Password, ImeAction.Go),
        hidden = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = { IconBtn(Icons.Eye, if (show) "Hide the password" else "Show the password", { show = !show }, tint = if (show) Accent else Muted) }, onDone = ::signIn,
    )
    ErrorLine(error)
    if (remember(server.url) { JellyfinApi.isExposed(server.url) }) Text(
        "This address isn't encrypted. Others on the way could read your password. Use https if your server has it.",
        Modifier.fillMaxWidth().clip(Radius.Field).background(WarnSoft).padding(12.dp), Warn, style = Type.Meta,
    )
    AppButton(if (busy) "Signing in…" else "Sign in", ::signIn, Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = name.isNotBlank() && !busy)
    if (server.quick) AppButton("Sign in with a code", onCode, Modifier.fillMaxWidth())
    AppButton("Change server", onChange, Modifier.fillMaxWidth(), ButtonKind.Ghost)
}

/** Shows a code to approve elsewhere, and signs in once it has been. */
@Composable
private fun CodeStep(graph: Graph, server: Server, onPassword: () -> Unit) {
    // the server ties a code to the device that asked for it: one id for every step
    val device = remember { graph.accounts.deviceIdForSignIn() }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        code = ""
        error = ""
        copied = false
        try {
            val start = graph.api.quickConnectStart(server.url, device)
            code = start.code
            var misses = 0
            while (true) {
                delay(2500)
                val approved = try {
                    graph.api.quickConnectApproved(server.url, device, start.secret).also { misses = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if ((e as? ServerException)?.status == 404) {
                        error = "That code has expired."
                        return@LaunchedEffect
                    }
                    if (++misses >= 5) {
                        error = "Could not reach the server."
                        return@LaunchedEffect
                    }
                    false
                }
                if (approved) {
                    graph.api.quickConnectSignIn(server.url, device, start.secret)
                    return@LaunchedEffect
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = if (e is ServerException) "Quick Connect did not work (${e.message})." else "Could not reach the server."
        }
    }
    Text(
        buildAnnotatedString {
            append("In a Jellyfin app where you're signed in, open your user menu, choose ")
            withStyle(SpanStyle(TextMain, fontWeight = FontWeight.SemiBold)) { append("Quick Connect") }
            append(" and enter this code:")
        },
        color = Muted,
    )
    if (error.isEmpty()) {
        Text(
            code.ifEmpty { "······" },
            Modifier.fillMaxWidth().tap(enabled = code.isNotEmpty(), label = "Copy", press = 0.98f) {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Quick Connect", code))) }
                copied = true
            }.padding(vertical = 10.dp).semantics {
                contentDescription = if (code.isEmpty()) "Getting a code" else code.toList().joinToString(" ")
                liveRegion = LiveRegionMode.Polite
            },
            style = Type.Code, textAlign = TextAlign.Center, maxLines = 1,
        )
        Text(if (copied) "Copied" else "Waiting for approval…", Modifier.fillMaxWidth(), Dim, style = Type.Meta, textAlign = TextAlign.Center)
    } else {
        ErrorLine(error)
        AppButton("Get a new code", { attempt++ }, Modifier.fillMaxWidth().firstFocus(), ButtonKind.Primary)
    }
    AppButton("Use a password instead", onPassword, Modifier.fillMaxWidth(), ButtonKind.Ghost)
}

// ---------- background ----------

/** Three soft lights that drift slowly. */
@Composable
private fun Modifier.glows(): Modifier {
    val drift = if (LocalReducedMotion.current) null else rememberInfiniteTransition(label = "glow").animateFloat(0f, 1f, infiniteRepeatable(tween(18_000, easing = Ease), RepeatMode.Reverse), label = "glow")
    return drawBehind {
        val t = drift?.value ?: 0.5f
        fun glow(color: Color, x: Float, y: Float, r: Float) {
            val center = Offset(size.width * x, size.height * y)
            val radius = size.maxDimension * r
            drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), center, radius), radius, center)
        }
        glow(Accent.copy(alpha = 0.35f), 0.15f + t * 0.1f, 0.1f + t * 0.05f, 0.5f)
        glow(Accent2.copy(alpha = 0.30f), 0.95f - t * 0.1f, 0.3f + t * 0.1f, 0.42f)
        glow(Color(0xFFFF8FC7).copy(alpha = 0.18f), 0.4f + t * 0.15f, 1f - t * 0.05f, 0.5f)
    }
}

@Composable
private fun Modifier.bobbing(): Modifier {
    if (LocalReducedMotion.current) return this
    val y = rememberInfiniteTransition(label = "bob").animateFloat(-2f, 2f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Reverse), label = "bob")
    return offset { androidx.compose.ui.unit.IntOffset(0, y.value.dp.roundToPx()) }
}
