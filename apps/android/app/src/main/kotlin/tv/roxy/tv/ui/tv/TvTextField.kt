package tv.roxy.tv.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.Text
import tv.roxy.tv.ui.theme.RoxyColors

/** How wide the ring about a field is while the remote is on it. */
internal val TvFieldRing = 3.dp

/**
 * A text field for the D-pad. The field itself is not in the focus order: a wrapper takes
 * focus (accent ring), so Up / Down move on without the TV keyboard popping up. OK hands
 * focus to the field, which opens the keyboard; Back closes it, the next Up / Down leaves.
 *
 * The ring stands about the field, as a card's frame does, and takes no room of its own: the
 * field is as large with the remote on it as without, and what is in it stays where it was.
 * (Drawn inside, it ate into the field: picture and words stood nearer its edge than before.)
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    password: Boolean = false,
    height: Dp = 50.dp,
    shape: Shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    background: Color = RoxyColors.surfaceHigh,
    textColor: Color = RoxyColors.onBackground,
    placeholderColor: Color = RoxyColors.muted,
    fontSize: androidx.compose.ui.unit.TextUnit = 16.sp,
    /** The ring about it, its picture and its cursor while the remote is on it. */
    accent: Color = RoxyColors.accent,
    /** What is left free at the field's ends: more for one with round ends, whose edge curves away from its picture. */
    inset: Dp = 14.dp,
    onDone: () -> Unit = {},
    /** The keyboard's Next key: finish here and call this (say, bump the next field's [editRequest]). Null keeps the platform's default. */
    onNext: (() -> Unit)? = null,
    /** Raise it to focus this field and open the keyboard at once (the field before it pressed Next). */
    editRequest: Int = 0,
) {
    val fieldFocus = remember { FocusRequester() }
    val wrapperFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val interaction = remember { MutableInteractionSource() }
    val wrapperFocused by interaction.collectIsFocusedAsState()
    var editing by remember { mutableStateOf(false) }
    // Typing starts on an OK press that began here. The release of the press that opened the
    // page (OK on a profile, on the rail) used to land on a field focused at once and pop the keyboard.
    var okDownHere by remember { mutableStateOf(false) }
    LaunchedEffect(editRequest) { if (editRequest > 0) { runCatching { wrapperFocus.requestFocus() }; editing = true } }
    // Where the cursor is, kept here: a field with words in it already (a playlist's name to change) is typed on from their
    // end. (Handed the words alone, Compose put the cursor before them.)
    var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val field = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
    LaunchedEffect(editing) { if (editing) { runCatching { fieldFocus.requestFocus() }; keyboard?.show() } }
    val ring = if (wrapperFocused || editing) accent else Color.Transparent
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .drawBehind {
                if (ring == Color.Transparent) return@drawBehind
                val w = TvFieldRing.toPx()
                val corner = (shape as? CornerBasedShape)?.topStart?.toPx(size, this) ?: 0f
                drawRoundRect(ring, topLeft = Offset(-w / 2, -w / 2), size = Size(size.width + w, size.height + w), cornerRadius = CornerRadius(corner + w / 2), style = Stroke(w))
            }
            .clip(shape)
            .background(background)
            .onKeyEvent { ev ->
                val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                when {
                    editing || !ok -> false
                    ev.type == KeyEventType.KeyDown -> { okDownHere = true; true }
                    ev.type == KeyEventType.KeyUp && okDownHere -> { okDownHere = false; editing = true; true }
                    else -> true // a release whose press happened elsewhere
                }
            }
            // Seen before the text field itself, which would otherwise swallow Up / Down as
            // cursor moves: while typing (keyboard already closed), Up / Down leave the
            // field and focus moves on from the wrapper; Back just stops typing.
            .onPreviewKeyEvent { ev ->
                when {
                    editing && ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionDown || ev.key == Key.DirectionUp) -> {
                        editing = false
                        keyboard?.hide()
                        runCatching { wrapperFocus.requestFocus() }
                        focusManager.moveFocus(if (ev.key == Key.DirectionDown) FocusDirection.Down else FocusDirection.Up)
                        true
                    }
                    editing && ev.type == KeyEventType.KeyDown && ev.key == Key.Back -> {
                        editing = false
                        keyboard?.hide()
                        runCatching { wrapperFocus.requestFocus() }
                        true
                    }
                    else -> false
                }
            }
            .focusRequester(wrapperFocus)
            .focusable(interactionSource = interaction)
            .padding(horizontal = inset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = if (wrapperFocused || editing) accent else placeholderColor, modifier = Modifier.size(22.dp))
        Box(modifier = Modifier.weight(1f).padding(start = if (icon != null) 12.dp else 0.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, color = placeholderColor, fontSize = fontSize, maxLines = 1)
            BasicTextField(
                value = field, onValueChange = { typed = it; if (it.text != value) onValueChange(it.text) }, singleLine = true,
                // (In the page's own letters: the words typed were in another face than the placeholder they take the place of.)
                textStyle = TextStyle(color = textColor, fontSize = fontSize, fontFamily = LocalTextStyle.current.fontFamily),
                cursorBrush = SolidColor(accent),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction, autoCorrectEnabled = false),
                // Every action key finishes typing: the Search key did nothing before.
                keyboardActions = KeyboardActions(
                    // The keyboard stays up: the next field takes it over.
                    onNext = if (onNext != null) ({ editing = false; onNext() }) else null,
                    onDone = { editing = false; keyboard?.hide(); onDone() },
                    onSearch = { editing = false; keyboard?.hide(); onDone() },
                    onGo = { editing = false; keyboard?.hide(); onDone() },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(fieldFocus)
                    .focusProperties { canFocus = editing }
                    // The field losing focus on its own (the keyboard going away on some
                    // TVs) hands focus back to the wrapper rather than to nothing.
                    .onFocusChanged { if (!it.isFocused && editing) { editing = false; runCatching { wrapperFocus.requestFocus() } } },
            )
        }
    }
}
