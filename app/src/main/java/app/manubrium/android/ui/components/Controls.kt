package app.manubrium.android.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.manubrium.android.ui.theme.*

// ---------- pressing and focus ----------

/** A ring around what a TV remote or keyboard is on. */
@Composable
fun Modifier.focusRing(source: InteractionSource, shape: Shape): Modifier {
    val focused by source.collectIsFocusedAsState()
    if (!focused) return this
    val color = if (LocalMetrics.current.tv) Color.White.copy(alpha = 0.85f) else Accent
    return drawWithContent {
        drawContent()
        val gap = 3.dp.toPx()
        translate(-gap, -gap) {
            drawOutline(shape.createOutline(Size(size.width + gap * 2, size.height + gap * 2), layoutDirection, this), color, style = Stroke(2.dp.toPx()))
        }
    }
}

/** Shrinks a little while pressed, and grows by [grow] while focused on a TV. */
@Composable
fun Modifier.pressScale(source: InteractionSource, press: Float = 0.97f, grow: Float = 1f): Modifier {
    if (LocalReducedMotion.current) return this
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (pressed) press else if (focused && LocalMetrics.current.tv) grow else 1f, tween(180, easing = Ease), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Everything that can be tapped uses this, so all of it works with a finger, a remote and TalkBack. */
@Composable
fun Modifier.tap(
    shape: Shape = Radius.Field,
    enabled: Boolean = true,
    label: String? = null,
    role: Role? = Role.Button,
    press: Float = 0.97f,
    onLong: (() -> Unit)? = null,
    longLabel: String? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return pressScale(source, press).focusRing(source, shape).clip(shape)
        .combinedClickable(source, androidx.compose.foundation.LocalIndication.current, enabled, label, role, longLabel, onLong, onClick = onClick)
}

/** On a TV, puts the remote here when the screen opens (but not when coming back to it). */
@Composable
fun Modifier.firstFocus(): Modifier {
    if (!LocalMetrics.current.tv) return this
    val focus = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    var done by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (done) return@LaunchedEffect
        withFrameNanos {}
        input.requestInputMode(InputMode.Keyboard) // nothing can have focus in touch mode
        done = runCatching { focus.requestFocus() }.isSuccess
    }
    return focusRequester(focus)
}

// ---------- buttons ----------

enum class ButtonKind { Primary, Glass, Ghost, Danger }

@Composable
fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Glass,
    icon: ImageVector? = null,
    small: Boolean = false,
    enabled: Boolean = true,
) {
    val (back, front, line) = when (kind) {
        ButtonKind.Primary -> Triple(Color.White, Ink, null)
        ButtonKind.Glass -> Triple(Color(0x1FFFFFFF), TextMain, Color(0x1AFFFFFF))
        ButtonKind.Ghost -> Triple(Color.Transparent, Muted, null)
        ButtonKind.Danger -> Triple(DangerSoft, ErrorText, DangerLine)
    }
    Box(
        modifier.alpha(if (enabled) 1f else 0.5f).tap(Radius.Pill, enabled, onClick = onClick).heightIn(min = 48.dp).padding(vertical = if (small) 6.dp else 0.dp),
        Alignment.Center, propagateMinConstraints = true,
    ) {
        Row(
            Modifier.clip(Radius.Pill).background(back).then(if (line != null) Modifier.border(1.dp, line, Radius.Pill) else Modifier)
                .heightIn(min = if (small) 36.dp else 48.dp).padding(horizontal = if (small) 14.dp else 20.dp, vertical = 4.dp),
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(if (small) 16.dp else 20.dp), front)
            Text(text, color = front, style = if (small) Type.Meta.copy(fontWeight = Type.Button.fontWeight) else Type.Button, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** [number] is written inside the icon, such as the seconds a skip button goes. */
@Composable
fun NumberedIcon(icon: ImageVector, number: Int?, name: String?, size: Dp, tint: Color) = Box(contentAlignment = Alignment.Center) {
    Icon(icon, name, Modifier.size(size), tint)
    // sized with the icon, not with the system's text size, or it wouldn't fit
    if (number != null) Text("$number", Modifier.clearAndSetSemantics {}, tint, fontSize = with(LocalDensity.current) { (size * 0.3f).toSp() }, fontWeight = FontWeight.Bold, maxLines = 1)
}

@Composable
fun IconBtn(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = TextMain, background: Color = Color.Transparent, box: Dp = 40.dp, enabled: Boolean = true, number: Int? = null) {
    Box(modifier.size(maxOf(48.dp, box)).alpha(if (enabled) 1f else 0.4f).tap(CircleShape, enabled, press = 0.92f, onClick = onClick).semantics { contentDescription = label }, Alignment.Center) {
        Box(Modifier.size(box).clip(CircleShape).background(background), Alignment.Center) { NumberedIcon(icon, number, null, 24.dp, tint) }
    }
}

/** The round back button, readable over any picture. */
@Composable
fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier) = IconBtn(Icons.Back, "Back", onClick, modifier, background = Color(0xCC141620))

// ---------- chips ----------

enum class ChipKind { Plain, Outline, Soft, Good, Warn, Off }

@Composable
fun Chip(text: String, kind: ChipKind = ChipKind.Plain, icon: ImageVector? = null, onClick: (() -> Unit)? = null) {
    val (back, front) = when (kind) {
        ChipKind.Plain -> Selected to TextMain
        ChipKind.Outline -> Color.Transparent to Muted
        ChipKind.Soft -> AccentSoft to AccentText
        ChipKind.Good -> GoodSoft to Good
        ChipKind.Warn -> WarnSoft to Warn
        ChipKind.Off -> Surface to Dim
    }
    Box(if (onClick != null) Modifier.tap(Radius.Chip, onClick = onClick).heightIn(min = 48.dp) else Modifier, Alignment.Center) {
        Row(
            Modifier.clip(Radius.Chip).background(back).then(if (kind == ChipKind.Outline) Modifier.border(1.dp, BorderStrong, Radius.Chip) else Modifier).padding(horizontal = 8.dp, vertical = 4.dp),
            Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(12.dp), front)
            Text(text, color = front, style = Type.Chip, textDecoration = if (kind == ChipKind.Off) TextDecoration.LineThrough else null)
        }
    }
}

/** A choice in a row of choices. [strong]: white when chosen. */
@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, strong: Boolean = false, icon: ImageVector? = null, iconTint: Color? = null) {
    val front = if (selected && strong) Ink else if (selected) TextMain else Muted
    Box(modifier.tap(Radius.Pill, onClick = onClick).heightIn(min = 48.dp).semantics { this.selected = selected }, Alignment.Center) {
        Row(
            Modifier.clip(Radius.Pill).background(if (selected && strong) Color.White else if (selected) Selected else Surface)
                .heightIn(min = if (strong) 40.dp else 36.dp).padding(horizontal = 16.dp, vertical = 4.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp), if (selected && strong) Ink else iconTint ?: front)
            Text(text, color = front, style = Type.Meta.copy(fontWeight = Type.Button.fontWeight), maxLines = 1)
        }
    }
}

@Composable
fun <T> Segmented(options: List<Pair<T, String>>, value: T, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.clip(Radius.Pill).background(Surface).selectableGroup()) {
        for ((id, label) in options) {
            val on = id == value
            Box(Modifier.tap(Radius.Pill, role = Role.Tab) { onPick(id) }.heightIn(min = 48.dp).semantics { selected = on }.padding(4.dp), Alignment.Center) {
                Text(label, Modifier.clip(Radius.Pill).background(if (on) Selected else Color.Transparent).padding(horizontal = 12.dp, vertical = 9.dp), if (on) TextMain else Muted, style = Type.Meta.copy(fontWeight = Type.Button.fontWeight), maxLines = 1)
            }
        }
    }
}

/** Chips that wrap onto more lines, for picking any number of [options]. */
@Composable
fun <T> ChoiceChips(options: List<Pair<T, String>>, chosen: Collection<T>, onToggle: (T) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((id, label) in options) Pill(label, id in chosen, { onToggle(id) }, icon = if (id in chosen) Icons.Check else null)
    }
}

// ---------- sheets and dialogs ----------

@Composable
fun BottomSheet(onClose: () -> Unit, title: String? = null, scroll: Boolean = true, handle: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), sheetMaxWidth = 560.dp, shape = Radius.Sheet, containerColor = Sheet, contentColor = TextMain, scrimColor = ScrimColor, dragHandle = if (handle) ({ BottomSheetDefaults.DragHandle() }) else null) {
        Column(Modifier.fillMaxWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(bottom = 16.dp)) {
            if (title != null) SheetTitle(title)
            content()
        }
    }
}

@Composable
fun SheetTitle(text: String) = Text(text.uppercase(), Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { contentDescription = text; heading() }, Dim, style = Type.Overline)

@Composable
fun SheetRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    icon: ImageVector? = null,
    tint: Color = TextMain,
    selected: Boolean = false,
    enabled: Boolean = true,
    leading: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp).alpha(if (enabled) 1f else 0.5f).tap(enabled = enabled, press = 1f, onClick = onClick).semantics { this.selected = selected }
            .heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        if (leading != null) leading() else if (icon != null) Icon(icon, null, Modifier.size(22.dp), if (tint == TextMain) Muted else tint)
        Column(Modifier.weight(1f)) {
            Text(text, color = tint, style = Type.Body)
            if (!hint.isNullOrEmpty()) Text(hint, color = Dim, style = Type.CardSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Check, null, Modifier.size(20.dp), Accent)
    }
}

@Composable
fun SheetDivider() = HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = Border)

@Composable
fun Confirm(title: String, text: String, action: String, onClose: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onClose,
    confirmButton = { AppButton(action, { onClose(); onConfirm() }, kind = ButtonKind.Danger, small = true) },
    dismissButton = { AppButton("Cancel", onClose, kind = ButtonKind.Ghost, small = true) },
    title = { Text(title, style = Type.Heading) },
    text = { Text(text, color = Muted, style = Type.Body) },
    containerColor = Sheet, shape = Radius.Dialog,
)

/** Asks for one line of text. */
@Composable
fun AskText(title: String, action: String, onClose: () -> Unit, start: String = "", placeholder: String = "", keyboard: KeyboardOptions = KeyboardOptions.Default, onDone: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(start) }
    val done = {
        if (text.isNotBlank()) {
            onClose()
            onDone(text.trim())
        }
    }
    AlertDialog(
        onClose,
        confirmButton = { AppButton(action, done, kind = ButtonKind.Primary, small = true, enabled = text.isNotBlank()) },
        dismissButton = { AppButton("Cancel", onClose, kind = ButtonKind.Ghost, small = true) },
        title = { Text(title, style = Type.Heading) },
        text = { Field(text, { text = it }, placeholder, keyboard = keyboard, onDone = done) },
        containerColor = Sheet, shape = Radius.Dialog,
    )
}

// ---------- fields ----------

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    shape: Shape = Radius.Field,
    hidden: VisualTransformation = VisualTransformation.None,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    onDone: (() -> Unit)? = null,
) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth(), singleLine = true, shape = shape, textStyle = Type.Body,
    // a name for TalkBack once something is typed and the placeholder is gone
    label = null, placeholder = { Text(placeholder, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    leadingIcon = leading, trailingIcon = trailing, visualTransformation = hidden, keyboardOptions = keyboard,
    keyboardActions = KeyboardActions(onAny = { if (onDone != null) onDone() else defaultKeyboardAction(keyboard.imeAction) }),
    colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = Surface2, unfocusedContainerColor = Surface2, focusedBorderColor = Accent, unfocusedBorderColor = ControlLine, cursorColor = Accent,
        focusedLeadingIconColor = Muted, unfocusedLeadingIconColor = Muted, focusedTrailingIconColor = Muted, unfocusedTrailingIconColor = Muted,
    ),
)

// ---------- states ----------

@Composable
fun Problem(text: String = "Could not reach your server.", modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 56.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Dim, textAlign = TextAlign.Center)
        if (onRetry != null) AppButton("Try again", onRetry, small = true)
    }
}

@Composable
fun Empty(text: String, modifier: Modifier = Modifier, action: @Composable (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 80.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Text(text, color = Dim, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

@Composable
fun ErrorLine(text: String, modifier: Modifier = Modifier) {
    if (text.isNotEmpty()) Text(text, modifier.semantics { liveRegion = LiveRegionMode.Polite }, ErrorText, style = Type.Meta)
}

@Composable
fun GradientBar(part: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    Box(modifier.fillMaxWidth().height(height).clip(Radius.Pill).background(Color(0x40FFFFFF))) {
        Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).height(height).clip(Radius.Pill).background(AccentGrad))
    }
}

// ---------- page layout ----------

/** Room for the system bars around a scrolling page. The bottom bar already clears its own. */
@Composable
fun pagePadding(top: Dp = 16.dp): PaddingValues {
    val m = LocalMetrics.current
    val edge = if (m.tv) 27.dp else 0.dp
    return PaddingValues(
        top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + top + edge,
        bottom = (if (m.compact) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()) + 24.dp + edge,
    )
}

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier, sub: String? = null, onBack: (() -> Unit)? = null, actions: @Composable (() -> Unit)? = null) {
    val m = LocalMetrics.current
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (onBack != null && !m.tv) BackButton(onBack, Modifier.padding(end = 4.dp))
        Column(Modifier.weight(1f)) {
            Text(text, Modifier.semantics { heading() }, style = if (m.wide) Type.ScreenLarge else Type.Screen, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, color = Dim, style = Type.Meta)
        }
        actions?.invoke()
    }
}

@Composable
fun RowTitle(text: String, modifier: Modifier = Modifier) = Text(text, modifier.semantics { heading() }, style = Type.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** A framed group of rows. */
@Composable
fun PanelBox(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(Radius.Panel).background(Panel).border(BorderStroke(1.dp, Border), Radius.Panel).padding(vertical = 12.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics { heading() }, style = Type.PanelTitle)
        content()
    }
}
